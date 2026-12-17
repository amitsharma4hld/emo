package com.amit.emopal.presentation.cabinmembers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amit.emopal.domain.billing.FeatureGate
import com.amit.emopal.domain.billing.PlanLimitsSource
import com.amit.emopal.domain.identity.CabinMember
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
    /** Cropped-face thumbnail paths, one per accepted sample so far — the running "X of Y good
     *  photos" tally the plan calls for. */
    val acceptedSamples: List<String> = emptyList(),
    /** Photos an existing member already has stored. Only a count and one thumbnail are kept per
     *  member (CabinMemberRepositoryImpl), so earlier crops can't be listed one by one. */
    val savedSamples: Int = 0,
    /** Pictures of the saved samples, oldest first: one per sample saved since crops are kept,
     *  else the member's thumbnail. */
    val savedPhotos: List<String> = emptyList(),
    val rejectionMessage: String? = null,
    val isProcessing: Boolean = false,
    /** The plan's cabin-member cap, set only when a new member can't be added because it's reached. */
    val planCap: Int? = null
) {
    val totalSamples: Int get() = savedSamples + acceptedSamples.size
    val canFinish: Boolean get() = totalSamples >= MIN_SAMPLES
    val remaining: Int get() = (MIN_SAMPLES - totalSamples).coerceAtLeast(0)
    val shownPhotos: List<String> get() = savedPhotos + acceptedSamples
    /** Saved samples with no picture: saved before every sample's crop was kept. */
    val previewsMissing: Int get() = (savedSamples - savedPhotos.size).coerceAtLeast(0)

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
                memberId = existingMember.id,
                savedSamples = existingMember.sampleCount
            )
            viewModelScope.launch {
                val photos = repository.samplePhotos(existingMember.id)
                    .ifEmpty { listOfNotNull(existingMember.thumbnailPath) }
                _state.update { it.copy(savedPhotos = photos.take(existingMember.sampleCount)) }
            }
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

    fun submitPhoto(imageUri: String) {
        val memberId = _state.value.memberId ?: return
        _state.update { it.copy(isProcessing = true, rejectionMessage = null) }
        viewModelScope.launch {
            when (val outcome = repository.addSample(memberId, imageUri)) {
                is FaceEmbedder.Outcome.Success -> _state.update {
                    it.copy(isProcessing = false, acceptedSamples = it.acceptedSamples + outcome.croppedImagePath)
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

    fun dismissRejection() = _state.update { it.copy(rejectionMessage = null) }
}
