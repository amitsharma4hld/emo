package com.amit.emopal.domain.model

/** Exists only once EMO has asked whose car this is and been told — see
 *  [com.amit.emopal.domain.ports.CarMemory]. Keyed by Bluetooth address, not a spoken name. */
data class Car(val id: Long, val address: String, val name: String)
