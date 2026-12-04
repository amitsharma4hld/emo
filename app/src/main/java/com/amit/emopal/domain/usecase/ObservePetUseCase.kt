package com.amit.emopal.domain.usecase

import com.amit.emopal.domain.model.Pet
import com.amit.emopal.domain.repository.PetRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

class ObservePetUseCase @Inject constructor(
    private val repository: PetRepository
) {
    operator fun invoke(): Flow<Pet> = repository.observePet()
}
