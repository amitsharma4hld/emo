package com.amit.emopal.presentation.cabinmembers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amit.emopal.data.sync.PrefsSyncStore
import com.amit.emopal.domain.sync.StableIds
import com.amit.emopal.domain.identity.CabinMember
import com.amit.emopal.domain.ports.CabinMemberRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** "Who EMO can recognise." Registration itself lives in [EnrollMemberViewModel] — this screen is
 *  just the list plus rename/delete, the same split [com.amit.emopal.presentation.memory.MemoryViewModel]
 *  draws between browsing what's remembered and the flows that create it. */
@HiltViewModel
class CabinMembersViewModel @Inject constructor(
    private val repository: CabinMemberRepository,
    private val faceFlags: PrefsSyncStore,
) : ViewModel() {

    val members: StateFlow<List<CabinMember>> =
        repository.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Members restored from the account whose face isn't on this phone yet: they show "Register face". */
    val needsFace: StateFlow<Set<String>> = repository.observeAll()
        .map { list ->
            list.filter { needsFaceReRegister(it, faceFlags.pulledFaceRegistered(StableIds.cabinMemberUuid(it.id))) }
                .map { it.id }.toSet()
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    fun rename(member: CabinMember, name: String, relationship: String?) = viewModelScope.launch {
        repository.rename(member.id, name, relationship)
    }

    fun delete(member: CabinMember) = viewModelScope.launch {
        repository.deleteMember(member.id)
    }
}

/** The account says this member has a face, but this phone holds no samples for them. */
fun needsFaceReRegister(member: CabinMember, pulledFaceRegistered: Boolean): Boolean =
    pulledFaceRegistered && member.sampleCount == 0
