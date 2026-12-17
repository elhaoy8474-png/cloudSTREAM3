package com.kodastream.app.downloads

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.kodastream.app.data.DownloadStore
import java.util.concurrent.TimeUnit

/**
 * The safety net behind the foreground service. The service keeps a download
 * running while the app is closed, but a phone restart, an app update or a
 * process kill the system does not recover leaves the queue sitting in storage
 * with nothing to start it. This job does one thing: ask the service to pick the
 * queue up. The engine stays where it is, in [DownloadService].
 */
class DownloadResumeWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val unfinished = hasUnfinishedDownloads(DownloadStore.current(applicationContext))
        if (!unfinished) return Result.success()
        // Background start limits can still refuse the service; WorkManager
        // backs off and tries again. After a few tries stop and leave it to the
        // next time the app is opened.
        if (runAttemptCount > 5) {
            Log.w(TAG, "doWork(): giving up after $runAttemptCount attempts")
            return Result.success()
        }
        return try {
            DownloadService.ensure(applicationContext)
            Result.success()
        } catch (t: Throwable) {
            Log.w(TAG, "doWork(): could not start the download service", t)
            Result.retry()
        }
    }

    private companion object {
        const val TAG = "DownloadResumeWorker"
    }
}

/**
 * One unique resume job, kept pending only while the queue has unfinished work.
 * [DownloadService.pump] keeps it in sync, and [DownloadBootReceiver] enqueues it
 * after a reboot.
 */
object DownloadResume {
    private const val TAG = "DownloadResume"
    const val UNIQUE_WORK = "download-resume"

    @Volatile
    private var scheduled = false

    fun sync(context: Context, unfinished: Boolean) {
        if (unfinished == scheduled) return
        scheduled = unfinished
        val workManager = WorkManager.getInstance(context)
        if (!unfinished) {
            workManager.cancelUniqueWork(UNIQUE_WORK)
            return
        }
        val request = OneTimeWorkRequestBuilder<DownloadResumeWorker>()
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        workManager.enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.KEEP, request)
    }

    /**
     * After a reboot or an app update. A receiver for BOOT_COMPLETED or
     * MY_PACKAGE_REPLACED may start a foreground service even on Android 12+, so
     * the direct start is tried first and the job is the fallback.
     */
    fun scheduleAfterBoot(context: Context) {
        if (!hasUnfinishedDownloads(DownloadStore.current(context))) {
            Log.d(TAG, "scheduleAfterBoot(): nothing unfinished")
            return
        }
        try {
            DownloadService.ensure(context)
            Log.d(TAG, "scheduleAfterBoot(): service started directly")
        } catch (t: Throwable) {
            Log.w(TAG, "scheduleAfterBoot(): direct start refused, leaving it to the job", t)
        }
        scheduled = true
        val request = OneTimeWorkRequestBuilder<DownloadResumeWorker>()
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.KEEP, request)
    }
}

/** True when the queue holds work that should be running. */
internal fun hasUnfinishedDownloads(downloads: List<DownloadStore.Download>): Boolean =
    downloads.any {
        it.state == DownloadStore.STATE_QUEUED || it.state == DownloadStore.STATE_DOWNLOADING
    }

/**
 * Boot, app-update and app-update-replace broadcast. Nothing else starts the
 * engine by itself after a restart, so this is the entry point that makes a
 * rebooted phone continue its downloads.
 */
class DownloadBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }
        DownloadResume.scheduleAfterBoot(context.applicationContext)
    }
}
