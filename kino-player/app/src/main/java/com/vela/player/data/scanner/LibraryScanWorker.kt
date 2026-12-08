package com.vela.player.data.scanner

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

@HiltWorker
class LibraryScanWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val libraryScanner: LibraryScanner
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return runCatching {
            libraryScanner.scanLibrary(generateThumbnails = true)
            Result.success()
        }.getOrElse {
            Result.retry()
        }
    }

    companion object {
        private const val UNIQUE_ONE_TIME = "vela_library_scan_now"
        private const val UNIQUE_PERIODIC = "vela_library_scan_periodic"

        fun enqueueImmediateScan(context: Context) {
            val request = OneTimeWorkRequestBuilder<LibraryScanWorker>().build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(UNIQUE_ONE_TIME, ExistingWorkPolicy.KEEP, request)
        }

        fun schedulePeriodicScan(context: Context) {
            val request = PeriodicWorkRequestBuilder<LibraryScanWorker>(
                repeatInterval = 1,
                repeatIntervalTimeUnit = TimeUnit.HOURS
            ).build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(UNIQUE_PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}

/**
 * Watches MediaStore Video changes so newly downloaded videos trigger an automatic debounced scan.
 */
class MediaStoreScanObserver(
    private val context: Context
) : ContentObserver(Handler(Looper.getMainLooper())) {

    private var lastTriggerMs = 0L

    override fun onChange(selfChange: Boolean) {
        val now = System.currentTimeMillis()
        if (now - lastTriggerMs < 4_000L) return
        lastTriggerMs = now
        LibraryScanWorker.enqueueImmediateScan(context)
    }

    fun register() {
        runCatching {
            context.contentResolver.registerContentObserver(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                true,
                this
            )
        }
    }

    fun unregister() {
        runCatching {
            context.contentResolver.unregisterContentObserver(this)
        }
    }
}
