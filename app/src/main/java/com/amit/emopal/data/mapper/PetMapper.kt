package com.amit.emopal.data.mapper

import com.amit.emopal.data.local.PetEntity
import com.amit.emopal.domain.model.Pet

fun PetEntity.toDomain(): Pet = Pet(id = id, name = name)

fun Pet.toEntity(): PetEntity = PetEntity(id = id, name = name)
