package com.amit.emopal.data.device

import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import android.util.Log
import com.amit.emopal.domain.ports.ClockActions
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [AlarmClock]'s public intents, answered by whichever clock app the phone ships — Samsung Clock,
 * Google Clock, Moto's. [AlarmClock.EXTRA_SKIP_UI] asks it to just set the thing and stay in the
 * background; a clock app that ignores the flag still sets it, it just shows itself too.
 * Needs only the normal-protection SET_ALARM permission, no runtime prompt.
 */
@Singleton
class AndroidClockActions @Inject constructor(
    @ApplicationContext private val context: Context
) : ClockActions {

    override fun setAlarm(hour: Int, minute: Int, label: String?): Boolean =
        launch(
            Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, hour)
                .putExtra(AlarmClock.EXTRA_MINUTES, minute)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                .apply { label?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) } }
        )

    override fun setTimer(seconds: Int, label: String?): Boolean =
        launch(
            Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                .apply { label?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) } }
        )

    private fun launch(intent: Intent): Boolean {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent); true }
            .onFailure { Log.w(TAG, "${intent.action} failed", it) }
            .getOrDefault(false)
            .also { Log.d(TAG, "${intent.action} -> $it") }
    }

    private companion object {
        const val TAG = "ClockActions"
    }
}
