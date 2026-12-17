package com.amit.emopal.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionServiceTypeTest {
    @Test
    fun `android 14 without camera or mic cannot run the service (type none is a crash)`() {
        assertFalse(CompanionService.canRunInForeground(sdk = 34, camera = false, microphone = false))
    }

    @Test
    fun `either permission is enough`() {
        assertTrue(CompanionService.canRunInForeground(sdk = 34, camera = false, microphone = true))
        assertTrue(CompanionService.canRunInForeground(sdk = 34, camera = true, microphone = false))
    }

    @Test
    fun `older android has no service types`() {
        assertTrue(CompanionService.canRunInForeground(sdk = 33, camera = false, microphone = false))
    }
}
