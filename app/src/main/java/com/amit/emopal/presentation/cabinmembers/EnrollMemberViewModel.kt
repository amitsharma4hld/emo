package com.amit.emopal.presentation.cabinmembers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amit.emopal.domain.billing.FeatureGate
import com.amit.emopal.domain.billing.PlanLimitsSource
import com.amit.emopal.domain.identity.CabinMember
import com.amit.emopal.domain.identity.MemberSample
import com.amit.emopal.domain.ports.CabinMemberRepository
import com.amit.emopal.domain.ports.Entitlements
import com.amit.emopal.domain.ports.FaceEmbedder
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class EnrollStep { NAME_ENTRY, CAPTURE }

data class EnrollUiState(
    val step: EnrollStep = EnrollStep.NAME_ENTRY,
    val name: String = "",
    val relationship: String = "",
    val memberId: String? = null,
    /** Every saved photo of this member, oldest first: the grid shows one tile per entry and the
     *  count is its size, so the two can't disagree. Reloaded from storage after every change. */
    val samples: List<MemberSample> = emptyList(),
    /** Photos added during this visit, for the "(N new)" note. */
    val newThisVisit: Int = 0,
    val rejectionMessage: String? = null,
    val isProcessing: Boolean = false,
    /** The plan's cabin-member cap, set only when a new member can't be added because it's reached. */
    val planCap: Int? = null
) {
    val totalSamples: Int get() = samples.size
    val canFinish: Boolean get() = totalSamples >= MIN_SAMPLES
    val remaining: Int get() = (MIN_SAMPLES - totalSamples).coerceAtLeast(0)
    /** Saved before pictures were kept: shown as "No picture" tiles. */
    val withoutPicture: Int get() = samples.count { it.photoPath == null }

    companion object { const val MIN_SAMPLES = 3 }
}

/** Drives [EnrollMemberScreen] for both "new member" and "add more samples to an existing one" —
 *  see [CabinMembersScreen]'s `EnrollTarget`. The two differ only in where the state machine
 *  starts: a fresh member begins at [EnrollStep.NAME_ENTRY], an existing one skips straight to
 *  [EnrollStep.CAPTURE] with its id already known. */
@HiltViewModel
class EnrollMemberViewModel @Inject constructor(
    private val repository: CabinMemberRepository,
    private val entitlements: Entitlements,
    private val planLimits: PlanLimitsSource
) : ViewModel() {

    private val _state = MutableStateFlow(EnrollUiState())
    val state: StateFlow<EnrollUiState> = _state.asStateFlow()
    private var initialized = false

    /** Safe to call every composition — only the first call (per instance) actually seeds state,
     *  since [androidx.hilt.navigation.compose.hiltViewModel] can hand back the same instance
     *  across recompositions. */
    fun initFor(existingMember: CabinMember?) {
        if (initialized) return
        initialized = true
        if (existingMember != null) {
            _state.value = EnrollUiState(
                step = EnrollStep.CAPTURE,
                name = existingMember.name,
                relationship = existingMember.relationship.orEmpty(),
                memberId = existingMember.id
            )
            viewModelScope.launch { reloadSamples() }
        } else {
            viewModelScope.launch { refreshPlanCap() }
        }
    }

    private fun limits() = planLimits.limits(entitlements.plan.value)

    /** Sets [EnrollUiState.planCap] when the plan has no room for another person. */
    private suspend fun refreshPlanCap() {
        val limits = limits()
        val full = !FeatureGate.canEnroll(limits, repository.observeAll().first().size)
        _state.update { it.copy(planCap = if (full) limits.cabinMembers else null) }
    }

    fun updateName(name: String) = _state.update { it.copy(name = name) }
    fun updateRelationship(relationship: String) = _state.update { it.copy(relationship = relationship) }

    fun proceedToCapture() {
        val name = _state.value.name.trim()
        if (name.isEmpty() || _state.value.planCap != null) return
        _state.update { it.copy(isProcessing = true) }
        viewModelScope.launch {
            refreshPlanCap()
            if (_state.value.planCap != null) {
                _state.update { it.copy(isProcessing = false) }
                return@launch
            }
            val member = repository.addMember(name, _state.value.relationship.trim().ifBlank { null })
            _state.update { it.copy(step = EnrollStep.CAPTURE, memberId = member.id, isProcessing = false) }
        }
    }

    private suspend fun reloadSamples() {
        val memberId = _state.value.memberId ?: return
        val samples = repository.samples(memberId)
        _state.update { it.copy(samples = samples) }
    }

    fun submitPhoto(imageUri: String) {
        val memberId = _state.value.memberId ?: return
        _state.update { it.copy(isProcessing = true, rejectionMessage = null) }
        viewModelScope.launch {
            when (repository.addSample(memberId, imageUri)) {
                is FaceEmbedder.Outcome.Success -> {
                    reloadSamples()
                    _state.update { it.copy(isProcessing = false, newThisVisit = it.newThisVisit + 1) }
                }
                FaceEmbedder.Outcome.NoFaceDetected -> _state.update {
                    it.copy(isProcessing = false, rejectionMessage = "No clear face found in that photo — try again.")
                }
                FaceEmbedder.Outcome.MultipleFacesDetected -> _state.update {
                    it.copy(isProcessing = false, rejectionMessage = "More than one face in that photo — try a solo shot.")
                }
            }
        }
    }

    /** Forgets one saved photo: EMO stops using it to recognise this person. */
    fun deletePhoto(sampleId: String) {
        val memberId = _state.value.memberId ?: return
        _state.update { st -> st.copy(samples = st.samples.filterNot { it.id == sampleId }) }
        viewModelScope.launch {
            repository.deleteSample(memberId, sampleId)
            reloadSamples()
        }
    }

    /** Retakes one saved photo in its place. If the new one is rejected, the old one stays. */
    fun replacePhoto(sampleId: String, imageUri: String) {
        val memberId = _state.value.memberId ?: return
        _state.update { it.copy(isProcessing = true, rejectionMessage = null) }
        viewModelScope.launch {
            when (repository.replaceSample(memberId, sampleId, imageUri)) {
                is FaceEmbedder.Outcome.Success -> {
                    reloadSamples()
                    _state.update { it.copy(isProcessing = false) }
                }
                FaceEmbedder.Outcome.NoFaceDetected -> _state.update {
                    it.copy(isProcessing = false, rejectionMessage = "No clear face found in that photo — kept the old one.")
                }
                FaceEmbedder.Outcome.MultipleFacesDetected -> _state.update {
                    it.copy(isProcessing = false, rejectionMessage = "More than one face in that photo — kept the old one.")
                }
            }
        }
    }

    fun dismissRejection() = _state.update { it.copy(rejectionMessage = null) }
}
