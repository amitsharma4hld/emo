package com.amit.emopal.domain.service

import com.amit.emopal.domain.model.DrivePersona
import com.amit.emopal.domain.ports.ProactiveStateStore
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The one place the current [DrivePersona] lives. Persisted through [ProactiveStateStore] for
 * the same reason a mute is — it has to be the same answer in a background nudge check as it
 * was in the foreground session that set it — and mirrored into a [StateFlow] so the UI and the
 * conversation loop can react to a change without polling.
 */
@Singleton
class PersonaController @Inject constructor(private val store: ProactiveStateStore) {

    private val _persona = MutableStateFlow(store.persona())
    val persona: StateFlow<DrivePersona> = _persona.asStateFlow()

    fun current(): DrivePersona = _persona.value

    fun set(persona: DrivePersona) {
        store.setPersona(persona)
        _persona.value = persona
    }
}
