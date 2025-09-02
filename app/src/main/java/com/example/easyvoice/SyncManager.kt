package com.example.easyvoice

import android.content.Context
import android.util.Log
import androidx.work.*
import com.example.easyvoice.workers.DownwardSyncWorker
import com.example.easyvoice.workers.SyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

object SyncManager {
    private const val TAG = "SyncManager"

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing = _isSyncing.asStateFlow()

    fun initialize(context: Context) {
        val workManager = WorkManager.getInstance(context)
        workManager.getWorkInfosByTagLiveData("SYNC_TAG").observeForever {
            val isRunning = it.any { workInfo -> workInfo.state == WorkInfo.State.RUNNING }
            _isSyncing.value = isRunning
            Log.d(TAG, "Sync running state updated: $isRunning")
        }
    }

    fun enqueueDownwardSync(context: Context, isImmediate: Boolean = false) {
        CoroutineScope(Dispatchers.IO).launch {
            Log.i(TAG, "Requesting downward sync.")
            val workRequest = OneTimeWorkRequestBuilder<DownwardSyncWorker>()
                .addTag("SYNC_TAG")
                .setExpedited(if (isImmediate) OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST else OutOfQuotaPolicy.DROP_WORK_REQUEST)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork("DOWNWARD_SYNC", ExistingWorkPolicy.KEEP, workRequest)
        }
    }

    fun enqueueUpwardSync(context: Context, isImmediate: Boolean = false) {
        CoroutineScope(Dispatchers.IO).launch {
            Log.i(TAG, "Requesting upward sync.")
            val workRequest = OneTimeWorkRequestBuilder<SyncWorker>()
                .addTag("SYNC_TAG")
                .setExpedited(if (isImmediate) OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST else OutOfQuotaPolicy.DROP_WORK_REQUEST)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork("UPWARD_SYNC", ExistingWorkPolicy.KEEP, workRequest)
        }
    }
}