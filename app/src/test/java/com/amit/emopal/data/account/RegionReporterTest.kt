package com.amit.emopal.data.account

import com.amit.emopal.data.FakePrefs
import com.amit.emopal.domain.account.AccountState
import com.amit.emopal.domain.account.ApiResult
import com.amit.emopal.domain.account.Me
import com.amit.emopal.domain.account.MeUser
import com.amit.emopal.domain.event.DrivingEvent
import com.amit.emopal.domain.ports.Region
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RegionReporterTest {
    private fun active(uid: String = "u1", offline: Boolean = false) =
        AccountState.Active(Me(MeUser(uid), "free", "default"), offline)

    private val state = MutableStateFlow<AccountState>(active())
    private val uid = MutableStateFlow<String?>("u1")
    private val store = RegionStore(FakePrefs())
    private var region: Region? = Region("Karnataka", "Bengaluru")
    private val calls = mutableListOf<Pair<String, String>>()
    private var result: ApiResult<Unit> = ApiResult.Ok(Unit)
    private var duringCall: () -> Unit = {}

    private fun reporter() = RegionReporter(
        accountState = state, currentUid = { uid.value }, events = MutableSharedFlow(),
        lastRegion = { region }, store = store,
        put = { s, c -> calls += s to c; duringCall(); result },
    )

    @Test fun reports_once_per_change() = runTest {
        val r = reporter()
        r.report(); r.report()
        assertEquals(listOf("Karnataka" to "Bengaluru"), calls)
        region = Region("Karnataka", "Mysuru")
        r.report()
        assertEquals(2, calls.size)
        assertEquals("Mysuru", calls[1].second)
    }

    @Test fun failed_report_is_retried_next_drive() = runTest {
        result = ApiResult.Unavailable("timeout")
        val r = reporter()
        r.report()
        result = ApiResult.Ok(Unit)
        r.report()
        assertEquals(2, calls.size)
        r.report()
        assertEquals(2, calls.size)
    }

    @Test fun skips_when_offline_not_active_or_region_incomplete() = runTest {
        val r = reporter()
        state.value = active(offline = true); r.report()
        state.value = AccountState.DebugBypass; r.report()
        state.value = AccountState.SignedOut; r.report()
        state.value = active()
        region = null; r.report()
        region = Region("", "Bengaluru"); r.report()
        region = Region("Karnataka", "  "); r.report()
        assertEquals(emptyList<Pair<String, String>>(), calls)
    }

    @Test fun drops_the_result_when_the_uid_changed_during_the_call() = runTest {
        duringCall = { uid.value = "u2" }
        reporter().report()
        assertNull(store.reported("u1"))
        assertNull(store.reported("u2"))
    }

    @Test fun a_second_account_on_the_phone_reports_again() = runTest {
        val r = reporter()
        r.report()
        state.value = active("u2"); uid.value = "u2"
        r.report()
        assertEquals(2, calls.size)
    }

    @Test fun reports_on_drive_end_only() = runTest {
        val events = MutableSharedFlow<DrivingEvent>()
        val r = RegionReporter(state, { uid.value }, events, { region }, store, { s, c -> calls += s to c; result })
        val job = Job()
        r.start(CoroutineScope(UnconfinedTestDispatcher(testScheduler) + job))
        events.emit(DrivingEvent.DriveStarted)
        assertEquals(0, calls.size)
        events.emit(DrivingEvent.DriveEnded)
        assertEquals(1, calls.size)
        job.cancel()
    }

    @Test fun a_fix_without_a_city_clears_the_stale_city() {
        store.record("Karnataka", "Bengaluru")
        store.record("Karnataka", "")
        assertNull(store.seen())
    }
}
