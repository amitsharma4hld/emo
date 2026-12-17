package com.amit.emopal.presentation.memory

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amit.emopal.domain.model.MemoryFact
import com.amit.emopal.domain.model.Place

@Composable
fun MemoryRoute(viewModel: MemoryViewModel = hiltViewModel(), onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    MemoryScreen(
        state = state,
        onForget = viewModel::forget,
        onForgetPlace = viewModel::forgetPlace,
        onForgetEverything = viewModel::forgetEverything,
        onBack = onBack
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryScreen(
    state: MemoryUiState,
    onForget: (MemoryFact) -> Unit,
    onForgetPlace: (Place) -> Unit,
    onForgetEverything: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)
    var confirmWipe by remember { mutableStateOf(false) }

    if (confirmWipe) {
        AlertDialog(
            onDismissRequest = { confirmWipe = false },
            title = { Text("Forget everything?") },
            text = { Text("Every remembered fact, person and place goes. The shared history (drives, games) stays.") },
            confirmButton = {
                TextButton(onClick = { confirmWipe = false; onForgetEverything() }) { Text("Forget") }
            },
            dismissButton = { TextButton(onClick = { confirmWipe = false }) { Text("Keep") } }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("What EMO remembers") },
                navigationIcon = { TextButton(onClick = onBack) { Text("← Back") } },
                actions = {
                    if (!state.isEmpty) {
                        TextButton(onClick = { confirmWipe = true }) { Text("Forget all") }
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item {
                Text(state.relationship.label, style = MaterialTheme.typography.titleLarge)
                Text(
                    "Built from drives, conversations, games and the things it's remembered — never shown as a score.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(16.dp))
            }

            if (state.achievements.isNotEmpty()) {
                item { SectionTitle("Shared history") }
                items(state.achievements, key = { "a:" + it.achievement.name }) { unlocked ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text(unlocked.achievement.title, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            unlocked.achievement.blurb,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                item { Spacer(Modifier.height(12.dp)) }
            }

            if (state.places.isNotEmpty()) {
                item { SectionTitle("Places") }
                items(state.places, key = { "p:" + it.name }) { place ->
                    ForgettableRow(
                        title = place.name,
                        subtitle = place.address,
                        onForget = { onForgetPlace(place) }
                    )
                }
                item { Spacer(Modifier.height(12.dp)) }
            }

            for (section in state.sections) {
                item(key = "s:" + section.category.name) { SectionTitle(section.category.label) }
                items(section.facts, key = { "f:" + it.id }) { fact ->
                    ForgettableRow(
                        title = fact.fact,
                        subtitle = fact.personName?.let { "about $it" },
                        onForget = { onForget(fact) }
                    )
                }
                item(key = "gap:" + section.category.name) { Spacer(Modifier.height(12.dp)) }
            }

            if (!state.isLoading && state.isEmpty) {
                item {
                    Text(
                        "Nothing yet. Tell EMO something worth keeping — a favourite artist, where home is — " +
                            "and it'll show up here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(bottom = 4.dp)
    )
}

@Composable
private fun ForgettableRow(title: String, subtitle: String?, onForget: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        TextButton(onClick = onForget) { Text("Forget") }
    }
}
