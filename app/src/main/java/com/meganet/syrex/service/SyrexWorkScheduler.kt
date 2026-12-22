package com.meganet.syrex.service

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/**
 * Fase 4 — Agenda a sincronização periódica com o bot (WorkManager).
 * Só corre com rede; não interfere com o ExecutorService nem com o WS.
 */
object SyrexWorkScheduler {

    private const val TAG = "SyrexWork"
    private const val WORK_NAME = "syrex_sync_periodico"

    fun agendar(context: Context) {
        try {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag("syrex_sync")
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, req)
            Log.i(TAG, "sync periódico agendado (15 min, só com rede)")
        } catch (e: Exception) {
            Log.w(TAG, "agendar: ${e.message}")
        }
    }

    fun cancelar(context: Context) {
        try {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_NAME)
            Log.i(TAG, "sync periódico cancelado")
        } catch (e: Exception) {
            Log.w(TAG, "cancelar: ${e.message}")
        }
    }
}
