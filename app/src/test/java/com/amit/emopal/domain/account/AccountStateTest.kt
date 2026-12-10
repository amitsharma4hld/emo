package com.amit.emopal.domain.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountStateTest {
    private val hour = 60L * 60 * 1000
    private fun me(uid: String = "u1") = Me(user = MeUser(uid = uid), plan = "free", planSource = "none")
    private fun cached(uid: String = "u1", at: Long = 0L) = CachedMe(uid, me(uid), at)

    @Test fun signedOutWhenNoUid() {
        assertEquals(AccountState.SignedOut, nextState(null, cached(), ApiResult.Ok(me()), 0))
    }

    @Test fun okIsActiveOnline() {
        assertEquals(AccountState.Active(me(), offline = false), nextState("u1", null, ApiResult.Ok(me()), 0))
    }

    @Test fun unavailableWithin71hHoldsCachedOffline() {
        val s = nextState("u1", cached(at = 0), ApiResult.Unavailable("io"), 71 * hour)
        assertEquals(AccountState.Active(me(), offline = true), s)
    }

    @Test fun unauthorizedWithinGraceAlsoHolds() {
        assertTrue(nextState("u1", cached(at = 0), ApiResult.Unauthorized, 10 * hour) is AccountState.Active)
    }

    @Test fun after73hChecking() {
        assertEquals(AccountState.Checking, nextState("u1", cached(at = 0), ApiResult.Unavailable("io"), 73 * hour))
    }

    @Test fun cacheOfAnotherUidIsNotUsed() {
        assertEquals(AccountState.Checking, nextState("u1", cached("other"), ApiResult.Unavailable("io"), 1 * hour))
    }

    @Test fun suspendedBeatsCache() {
        assertEquals(AccountState.Suspended, nextState("u1", cached(at = 0), ApiResult.Suspended, 1 * hour))
    }

    @Test fun notFoundKeepsUsableCacheElseChecking() {
        assertEquals(AccountState.Active(me(), offline = true), nextState("u1", cached(at = 0), ApiResult.NotFound, 1 * hour))
        assertEquals(AccountState.Checking, nextState("u1", null, ApiResult.NotFound, 1 * hour))
    }

    @Test fun notAskedYetUsesFreshCache() {
        assertEquals(AccountState.Active(me(), offline = true), nextState("u1", cached(at = 0), null, 1 * hour))
        assertEquals(AccountState.Checking, nextState("u1", null, null, 0))
    }

    @Test fun onlyActiveAndBypassAllowTheCompanion() {
        assertTrue(AccountState.Active(me(), false).allowsCompanion)
        assertTrue(AccountState.DebugBypass.allowsCompanion)
        assertTrue(!AccountState.Checking.allowsCompanion)
        assertTrue(!AccountState.Suspended.allowsCompanion)
        assertTrue(!AccountState.SignedOut.allowsCompanion)
        assertTrue(!AccountState.NotConfigured.allowsCompanion)
    }

    @Test fun whileDrivingAStaleCacheStillHolds() {
        assertEquals(
            AccountState.Active(me(), offline = true),
            nextState("u1", cached(at = 0), ApiResult.Unavailable("io"), 100 * hour, moving = true),
        )
        assertEquals(AccountState.Checking, nextState("u1", cached("other"), ApiResult.Unavailable("io"), 1 * hour, moving = true))
    }
}
