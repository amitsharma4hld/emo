package com.amit.emopal.presentation.memory

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.Place
import androidx.compose.ui.graphics.vector.ImageVector
import com.amit.emopal.presentation.components.EmoCard
import com.amit.emopal.presentation.components.EmoTopBar
import com.amit.emopal.presentation.components.IconTile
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
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            EmoTopBar(title = "What EMO remembers", onBack = onBack)
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                EmoCard(color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f), border = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconTile(Icons.Outlined.Favorite, size = 48.dp)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(state.relationship.label, style = MaterialTheme.typography.headlineSmall)
                            Text(
                                "Built from drives, conversations, games and the things it's remembered — never shown as a score.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (!state.isEmpty) {
                        // Here rather than in the top bar: next to the title it cut it to "What EMO re…".
                        TextButton(onClick = { confirmWipe = true }, modifier = Modifier.align(Alignment.End)) {
                            Text("Forget all", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            if (state.achievements.isNotEmpty()) {
                item { SectionTitle("Shared history") }
                items(state.achievements, key = { "a:" + it.achievement.name }) { unlocked ->
                    EmoCard {
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconTile(Icons.Outlined.EmojiEvents)
                            Column(Modifier.weight(1f)) {
                                Text(unlocked.achievement.title, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    unlocked.achievement.blurb,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(12.dp)) }
            }

            if (state.places.isNotEmpty()) {
                item { SectionTitle("Saved places") }
                items(state.places, key = { "p:" + it.name }) { place ->
                    ForgettableRow(
                        title = place.name,
                        subtitle = place.address,
                        onForget = { onForgetPlace(place) },
                        icon = Icons.Outlined.Place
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
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
    )
}

@Composable
private fun ForgettableRow(title: String, subtitle: String?, onForget: () -> Unit, icon: ImageVector? = null) {
    EmoCard(contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (icon != null) IconTile(icon)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (subtitle != null) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            TextButton(onClick = onForget) { Text("Forget", color = MaterialTheme.colorScheme.error) }
        }
    }
}
