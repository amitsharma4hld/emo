package com.amit.emopal.service

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.amit.emopal.data.account.AccountRepository
import com.amit.emopal.data.media.FillerLibrary
import com.amit.emopal.domain.account.allowsCompanion
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/** Records EMO's filler and cap clips in the background, on an unmetered network. Retries until all exist. */
@HiltWorker
class FillerRecordingWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val fillers: FillerLibrary,
    private val account: AccountRepository
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        // Recording calls Gemini: not before the account is allowed.
        if (!account.state.value.allowsCompanion) return Result.retry()
        fillers.ensureRecorded()
        return if (fillers.isComplete()) Result.success() else Result.retry()
    }

    companion object {
        private const val WORK_NAME = "filler_recording"

        /** Unique work, KEEP: calling it on every launch costs nothing once queued or done. */
        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<FillerRecordingWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
        }
    }
}
