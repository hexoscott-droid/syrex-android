package com.meganet.syrex.service

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.meganet.syrex.data.ContadorStore
import com.meganet.syrex.data.FilaLocalStore
import com.meganet.syrex.data.PedidoStore
import com.meganet.syrex.settings.SyrexSettings
import com.meganet.syrex.util.CacheSync
import com.meganet.syrex.util.Heartbeat
import com.meganet.syrex.util.NetworkGate

/**
 * Fase 4 — Sincronização periódica com o bot quando o serviço está parado
 * ou a rede voltou. Usa o mesmo heartbeat (mesmo payload) e não recebe
 * pedidos; o trabalho real continua a passar pela fila local.
 */
class SyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        private const val TAG = "SyrexSyncWorker"
    }

    override suspend fun doWork(): Result {
        return try {
            val ctx = applicationContext
            val settings = SyrexSettings(ctx)
            if (!settings.motorOn) return Result.success()
            // Com o ExecutorService a correr, o heartbeat normal já cobre a sincronia.
            if (ExecutorService.isRunning) return Result.success()
            CacheSync.registrar(ctx)
            NetworkGate.init(ctx)
            if (!NetworkGate.refresh()) return Result.retry()
            val contador = ContadorStore(settings)
            val pedidos = PedidoStore(ctx)
            val fila = FilaLocalStore(ctx)
            val (ok, msg) = Heartbeat.forcarAgora(ctx, settings, contador, pedidos, fila)
            Log.i(TAG, "sync periódico: $ok — $msg")
            Result.success()
        } catch (e: Exception) {
            Log.w(TAG, "sync falhou: ${e.message}")
            Result.retry()
        }
    }
}
