package com.amit.emopal.domain.model

/**
 * A named destination — "home", "office", "mum's place" — so "take me home" doesn't need an
 * address every time. Stored as whatever the person said the address was; the navigation app
 * does the geocoding. See [com.amit.emopal.domain.ports.PlaceMemory].
 */
data class Place(val name: String, val address: String)
