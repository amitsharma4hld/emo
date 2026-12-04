package com.amit.emopal.presentation.memory

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amit.emopal.domain.model.MemoryCategory
import com.amit.emopal.domain.model.MemoryFact
import com.amit.emopal.domain.model.RelationshipLevel
import com.amit.emopal.domain.ports.CompanionJournal
import com.amit.emopal.domain.ports.MemoryStore
import com.amit.emopal.domain.ports.PlaceMemory
import com.amit.emopal.domain.ports.UnlockedAchievement
import com.amit.emopal.domain.model.Place
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * "What EMO remembers." Every fact, every named place, and the shared history — all deletable.
 * This screen is the privacy promise made visible: nothing EMO keeps is hidden from the person
 * it's about.
 */
@HiltViewModel
class MemoryViewModel @Inject constructor(
    private val memory: MemoryStore,
    private val places: PlaceMemory,
    journal: CompanionJournal
) : ViewModel() {

    val uiState: StateFlow<MemoryUiState> = combine(
        memory.observeAll(),
        places.observeAll(),
        journal.observeStats().map { RelationshipLevel.from(it) },
        journal.observeUnlocked()
    ) { facts, knownPlaces, level, unlocked ->
        MemoryUiState(
            isLoading = false,
            relationship = level,
            achievements = unlocked,
            places = knownPlaces,
            sections = facts.groupBy { it.category }
                .toSortedMap(compareBy { it.ordinal })
                .map { (category, items) -> MemorySection(category, items) }
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MemoryUiState())

    fun forget(fact: MemoryFact) = viewModelScope.launch { memory.forget(fact.id) }
    fun forgetPlace(place: Place) = viewModelScope.launch { places.forget(place.name) }
    fun forgetEverything() = viewModelScope.launch {
        memory.forgetEverything()
        places.forgetAll()
    }
}

data class MemoryUiState(
    val isLoading: Boolean = true,
    val relationship: RelationshipLevel = RelationshipLevel.NEW_COMPANION,
    val achievements: List<UnlockedAchievement> = emptyList(),
    val places: List<Place> = emptyList(),
    val sections: List<MemorySection> = emptyList()
) {
    val isEmpty: Boolean get() = sections.isEmpty() && places.isEmpty()
}

data class MemorySection(val category: MemoryCategory, val facts: List<MemoryFact>)
