package com.amit.emopal.presentation.plans

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.Alignment
import com.amit.emopal.presentation.components.EmoCard
import com.amit.emopal.presentation.components.EmoChip
import com.amit.emopal.presentation.components.EmoPill
import com.amit.emopal.presentation.components.EmoTopBar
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
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { EmoTopBar(title = "Plans", onBack = onBack) },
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
                EmoChip("Monthly", selected = !state.yearly, onClick = { onYearly(false) })
                EmoChip("Yearly", selected = state.yearly, onClick = { onYearly(true) })
            }
            for (card in state.cards) PlanCardView(card, state.yearly, onBuy = { onBuy(card.plan) })
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun PlanCardView(card: PlanCard, yearly: Boolean, onBuy: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    EmoCard(
        border = if (card.isCurrent) colors.primary else colors.outlineVariant,
        color = if (card.isCurrent) colors.surfaceContainer else colors.surfaceContainerLow,
        contentPadding = PaddingValues(20.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(card.plan.label(), style = MaterialTheme.typography.headlineSmall)
                if (card.isCurrent) EmoPill("CURRENT PLAN", emphasis = true)
            }
            Text(card.plan.tagline(), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            Text(card.price, style = MaterialTheme.typography.headlineLarge, color = colors.primary)
            Spacer(Modifier.height(4.dp))
            for (row in card.rows) BenefitRow(row)
            val label = when (card.action) {
                CardAction.NONE -> null
                CardAction.CHOOSE -> "Choose ${card.plan.label()}"
                CardAction.SWITCH_PERIOD -> if (yearly) "Switch to yearly" else "Switch to monthly"
            }
            if (label != null) {
                Spacer(Modifier.height(8.dp))
                if (card.isCurrent) {
                    OutlinedButton(onClick = onBuy, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text(label) }
                } else {
                    Button(onClick = onBuy, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text(label) }
                }
            }
        }
    }
}

/** One "feature: value" row. "—" means the plan doesn't include it (dimmed, no check); "✓" is
 *  just the check; anything else ("10", "basic", "name + 2 places") is shown on the right. */
@Composable
private fun BenefitRow(row: String) {
    val colors = MaterialTheme.colorScheme
    val feature = row.substringBeforeLast(": ")
    val value = if (row.contains(": ")) row.substringAfterLast(": ").trim() else ""
    val included = value != "—"
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
        Icon(
            if (included) Icons.Rounded.CheckCircle else Icons.Rounded.RemoveCircleOutline,
            contentDescription = if (included) "Included" else "Not included",
            tint = if (included) colors.primary else colors.outlineVariant,
            modifier = Modifier.padding(top = 2.dp).size(18.dp)
        )
        Text(
            feature,
            style = MaterialTheme.typography.bodyMedium,
            color = if (included) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.55f),
            modifier = Modifier.weight(1f)
        )
        if (included && value.isNotEmpty() && value != "✓") {
            Text(value, style = MaterialTheme.typography.labelLarge, color = colors.primary)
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
