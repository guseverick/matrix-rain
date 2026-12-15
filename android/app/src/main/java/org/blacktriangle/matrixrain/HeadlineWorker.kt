// SPDX-License-Identifier: GPL-3.0-or-later
package org.blacktriangle.matrixrain

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

private const val UNIQUE_WORK_NAME = "headline-fetch"
// WorkManager's own floor for PeriodicWorkRequest is 15 minutes regardless
// of what's requested below it.
private const val INTERVAL_MINUTES = 30L

class HeadlineWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            HeadlineFetcher.fetchAndCache(applicationContext)
            Result.success()
        } catch (e: Exception) {
            // A transient network hiccup shouldn't spam retries forever —
            // next periodic run (30 min) will just try again.
            Result.success()
        }
    }

    companion object {
        /** Call on app start and whenever the "auto-update" setting changes.
         * UPDATE (not KEEP) so a future interval/constraint change here
         * actually reaches an already-enqueued schedule instead of being
         * silently ignored forever. */
        fun scheduleOrCancel(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(UNIQUE_WORK_NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<HeadlineWorker>(INTERVAL_MINUTES, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            wm.enqueueUniquePeriodicWork(UNIQUE_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        /** One-shot immediate fetch — called right after Settings is saved so
         * a changed RSS feed list (or a freshly-enabled auto-update) doesn't
         * wait up to INTERVAL_MINUTES to take effect. Doesn't touch the
         * periodic schedule above. */
        fun runOnceNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<HeadlineWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueue(request)
        }
    }
}
