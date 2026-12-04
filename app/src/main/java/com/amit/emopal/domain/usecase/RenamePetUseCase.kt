package com.amit.emopal.domain.usecase

import com.amit.emopal.domain.repository.PetRepository
import javax.inject.Inject

class RenamePetUseCase @Inject constructor(
    private val repository: PetRepository
) {
    suspend operator fun invoke(name: String) {
        val trimmed = name.trim().take(MAX_LENGTH)
        if (trimmed.isNotEmpty()) repository.rename(trimmed)
    }

    private companion object { const val MAX_LENGTH = 16 }
}
