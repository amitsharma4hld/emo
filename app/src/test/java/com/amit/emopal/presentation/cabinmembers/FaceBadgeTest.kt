package com.amit.emopal.presentation.cabinmembers

import com.amit.emopal.domain.identity.CabinMember
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceBadgeTest {
    private fun member(samples: Int) = CabinMember("m", "Asha", null, samples, null, 0, 0)

    @Test fun shows_when_the_account_has_a_face_but_this_phone_has_none() =
        assertTrue(needsFaceReRegister(member(0), pulledFaceRegistered = true))

    @Test fun hidden_once_this_phone_has_samples() =
        assertFalse(needsFaceReRegister(member(2), pulledFaceRegistered = true))

    @Test fun hidden_when_the_account_never_had_a_face() =
        assertFalse(needsFaceReRegister(member(0), pulledFaceRegistered = false))
}
