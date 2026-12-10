package com.amit.emopal.data.account

import com.amit.emopal.data.FakePrefs
import com.amit.emopal.domain.account.AccountState
import com.amit.emopal.domain.account.ApiResult
import com.amit.emopal.domain.account.Me
import com.amit.emopal.domain.account.MeUser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceRegistrarTest {
    private fun active(uid: String = "u1", offline: Boolean = false) =
        AccountState.Active(Me(MeUser(uid), "free", "default"), offline)

    private val state = MutableStateFlow<AccountState>(active())
    private val uid = MutableStateFlow<String?>("u1")
    private val prefs = FakePrefs()
    private var token: String? = "tok1"
    private val calls = mutableListOf<Pair<String, String>>()
    private var result: ApiResult<Unit> = ApiResult.Ok(Unit)
    private var duringCall: () -> Unit = {}

    private fun registrar() = DeviceRegistrar(
        accountState = state, currentUid = { uid.value }, prefs = prefs, appVersion = "1.2",
        fetchToken = { token },
        put = { t, v -> calls += t to v; duringCall(); result },
    )

    @Test fun registers_once_per_uid_and_token() = runTest {
        val r = registrar()
        r.registerCurrent(); r.registerCurrent()
        assertEquals(listOf("tok1" to "1.2"), calls)
        r.onNewToken("tok2")
        r.onNewToken("tok2")
        assertEquals(listOf("tok1" to "1.2", "tok2" to "1.2"), calls)
    }

    @Test fun a_new_account_with_the_same_token_registers_again() = runTest {
        val r = registrar()
        r.registerCurrent()
        state.value = active("u2"); uid.value = "u2"
        r.registerCurrent()
        assertEquals(2, calls.size)
    }

    @Test fun failure_is_not_remembered() = runTest {
        result = ApiResult.Unavailable("x")
        val r = registrar()
        r.registerCurrent()
        result = ApiResult.Ok(Unit)
        r.registerCurrent()
        assertEquals(2, calls.size)
    }

    @Test fun nothing_without_an_online_active_account_or_a_token() = runTest {
        val r = registrar()
        state.value = active(offline = true); r.registerCurrent(); r.onNewToken("t")
        state.value = AccountState.DebugBypass; r.registerCurrent()
        state.value = AccountState.SignedOut; r.registerCurrent()
        state.value = active(); token = null; r.registerCurrent()
        r.onNewToken("")
        assertEquals(emptyList<Pair<String, String>>(), calls)
    }

    @Test fun drops_the_result_when_the_uid_changed_during_the_call() = runTest {
        duringCall = { uid.value = "u2" }
        val r = registrar()
        r.registerCurrent()
        duringCall = {}
        state.value = active("u1"); uid.value = "u1"
        r.registerCurrent() // not remembered, so it registers again
        assertEquals(2, calls.size)
    }

    @Test fun token_unavailable_is_silent() = runTest {
        token = null
        registrar().registerCurrent()
        assertNull(prefs.getString("uid", null))
    }
}
