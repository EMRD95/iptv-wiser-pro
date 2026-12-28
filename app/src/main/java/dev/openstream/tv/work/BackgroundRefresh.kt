package dev.openstream.tv.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.openstream.tv.container
import dev.openstream.tv.data.prefs.AppPrefs
import java.util.concurrent.TimeUnit

/** Periodic playlist / EPG refresh executed by WorkManager. */
class RefreshWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        val prefs = AppPrefs(app)
        if (!prefs.backgroundUpdate) return Result.success()
        val repo = app.container.repo
        val profiles = repo.profiles()
        val active = profiles.firstOrNull { it.id == prefs.activeProfileId } ?: profiles.firstOrNull()
        if (active == null) return Result.success()
        return try {
            repo.sync(active.id, includeEpg = true)
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }
}

object BackgroundRefresh {
    private const val UNIQUE_NAME = "openstream_content_refresh"

    fun schedule(context: Context) {
        val prefs = AppPrefs(context)
        val wm = WorkManager.getInstance(context)
        if (!prefs.backgroundUpdate) {
            wm.cancelUniqueWork(UNIQUE_NAME)
            return
        }
        val hours = prefs.backgroundIntervalHours.coerceAtLeast(1).toLong()
        val request = PeriodicWorkRequestBuilder<RefreshWorker>(hours, TimeUnit.HOURS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()
        wm.enqueueUniquePeriodicWork(UNIQUE_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_NAME)
    }
}
