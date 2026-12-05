package com.amit.emopal.domain.service

import com.amit.emopal.domain.model.DriverLanguage
import javax.inject.Inject
import javax.inject.Singleton

/** Remembers which language the driver last spoke in, for EMO's offline safety lines. */
@Singleton
class DriverLanguageTracker @Inject constructor() {
    @Volatile var current: DriverLanguage = DriverLanguage.DEFAULT
        private set

    fun heard(text: String) {
        DriverLanguage.detect(text)?.let { current = it }
    }
}
