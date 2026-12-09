package com.amit.emopal.presentation.plans

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amit.emopal.domain.billing.Plan
import com.amit.emopal.presentation.theme.Glow
import com.amit.emopal.presentation.theme.InkMuted
import com.amit.emopal.presentation.theme.ShellElevated

@Composable
fun PlansRoute(viewModel: PlansViewModel = hiltViewModel(), onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    PlansScreen(
        state = state,
        onYearly = viewModel::setYearly,
        onBuy = { plan -> viewModel.buy(plan) { context.findActivity() } },
        onNoticeShown = viewModel::noticeShown,
        onBack = onBack
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlansScreen(
    state: PlansUiState,
    onYearly: (Boolean) -> Unit,
    onBuy: (Plan) -> Unit,
    onNoticeShown: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.notice) {
        state.notice?.let {
            snackbar.showSnackbar(it)
            onNoticeShown()
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Plans") },
                navigationIcon = { TextButton(onClick = onBack) { Text("← Back") } }
            )
        },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !state.yearly, onClick = { onYearly(false) }, label = { Text("Monthly") })
                FilterChip(selected = state.yearly, onClick = { onYearly(true) }, label = { Text("Yearly") })
            }
            for (card in state.cards) PlanCardView(card, state.yearly, onBuy = { onBuy(card.plan) })
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun PlanCardView(card: PlanCard, yearly: Boolean, onBuy: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = ShellElevated)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(card.plan.label(), style = MaterialTheme.typography.titleLarge)
                if (card.isCurrent) Text("Current plan", style = MaterialTheme.typography.labelLarge, color = Glow)
            }
            Text(card.price, style = MaterialTheme.typography.titleMedium, color = Glow)
            Text(card.plan.tagline(), style = MaterialTheme.typography.bodySmall, color = InkMuted)
            Spacer(Modifier.height(4.dp))
            for (row in card.rows) Text(row, style = MaterialTheme.typography.bodyMedium)
            val label = when (card.action) {
                CardAction.NONE -> null
                CardAction.CHOOSE -> "Choose ${card.plan.label()}"
                CardAction.SWITCH_PERIOD -> if (yearly) "Switch to yearly" else "Switch to monthly"
            }
            if (label != null) {
                Spacer(Modifier.height(8.dp))
                Button(onClick = onBuy, modifier = Modifier.fillMaxWidth()) { Text(label) }
            }
        }
    }
}

private fun Plan.label() = when (this) {
    Plan.FREE -> "Free"
    Plan.PLUS -> "Plus"
    Plan.PRO -> "Pro"
    Plan.MAX -> "Max"
}

private fun Plan.tagline() = when (this) {
    Plan.FREE -> "For trying EMO"
    Plan.PLUS -> "For a private car and the daily commute"
    Plan.PRO -> "For commercial and long-shift drivers"
    Plan.MAX -> "Everything EMO supports"
}
