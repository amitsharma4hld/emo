package com.amit.emopal.service

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/**
 * One-shot, not a repeating timer — a companion that keeps pinging after being dismissed is
 * exactly the annoyance [CompanionService.onTaskRemoved] already exists to avoid. [schedule] is
 * called from there; [cancel] from [com.amit.emopal.presentation.home.HomeViewModel.ensureListening]
 * the moment the app is open again, however it was opened.
 */
object ProactiveNudgeScheduler {
    private const val WORK_NAME = "proactive_nudge"
    private const val DELAY_MINUTES = 20L

    fun schedule(context: Context) {
        val request = OneTimeWorkRequestBuilder<ProactiveNudgeWorker>()
            .setInitialDelay(DELAY_MINUTES, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
    }
}
