package com.vela.player.data.scanner

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.vela.player.data.preferences.UserPreferencesRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

@HiltWorker
class PeriodicBackupWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val preferencesRepository: UserPreferencesRepository,
    private val backupManager: BackupManager
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val settings = preferencesRepository.settingsFlow.first()
        if (!settings.autoBackupToDocuments) return Result.success()
        backupManager.writePeriodicBackupToDocuments()
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "vela_periodic_documents_backup"

        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<PeriodicBackupWorker>(24, TimeUnit.HOURS).build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
