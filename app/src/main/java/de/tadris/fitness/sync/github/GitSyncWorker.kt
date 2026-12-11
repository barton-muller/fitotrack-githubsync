/*
 * Copyright (c) 2026 barton-muller
 *
 * This file is part of FitoTrack
 *
 * FitoTrack is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     FitoTrack is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package de.tadris.fitness.sync.github

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Syncs now and then in the background, so that nothing stays on the phone when a sync after a workout did not go through. */
class GitSyncWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    override fun doWork(): Result {
        val sync = GitHubSync(applicationContext)
        if (sync.target == null) return Result.success()
        return try {
            sync.sync()
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    companion object {
        private const val NAME = "git-sync-periodic"

        private const val NAME_LAUNCH = "git-sync-launch"

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }

        /** Plans the periodic sync when a repo is connected and cancels it otherwise. [now] also syncs once soon. Safe to call often. */
        fun plan(context: Context, now: Boolean = false) {
            val work = WorkManager.getInstance(context)
            if (GitHubSync(context).target == null) {
                work.cancelUniqueWork(NAME)
                return
            }
            val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            if (now) {
                work.enqueueUniqueWork(
                    NAME_LAUNCH, ExistingWorkPolicy.KEEP,
                    OneTimeWorkRequestBuilder<GitSyncWorker>().setConstraints(constraints).build(),
                )
            }
            val request = PeriodicWorkRequestBuilder<GitSyncWorker>(6, TimeUnit.HOURS, 1, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            work.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
