package com.meganet.syrex.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.meganet.syrex.data.SimCardTracker
import com.meganet.syrex.util.CacheSync

/**
 * Recebe o aviso do sistema quando o estado do SIM muda e verifica se o
 * cartão foi trocado. Se mudou, o contador desse SIM é resetado.
 */
class SimCardReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        try {
            CacheSync.registrar(context)
            SimCardTracker.verificarTroca(context)
        } catch (_: Exception) {
        }
    }
}
