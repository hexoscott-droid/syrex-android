package com.meganet.syrex.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.meganet.syrex.util.SyrexLog

/**
 * Recebe cliques nos botões da notificação persistente.
 *
 * Actualmente suporta apenas "⏹ Desligar".
 * Pausar/Retomar será adicionado quando ExecutorService estiver preparado
 * para receber essas acções (ACTION_PAUSE / ACTION_RESUME + botão na notificação).
 */
class ExecutorActionReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "SyrexNotifAction"
        const val ACTION_DESLIGAR = "com.meganet.syrex.action.DESLIGAR"
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_DESLIGAR -> {
                Log.i(TAG, "Desligar via notificação")
                SyrexLog.i("NOTIF", "Desligar")
                val stopIntent = Intent(context, ExecutorService::class.java).apply {
                    action = ExecutorService.ACTION_STOP
                }
                try {
                    context.startService(stopIntent)
                } catch (e: Exception) {
                    Log.w(TAG, "ACTION_STOP falhou (${e.message}) — fallback stopService")
                    context.stopService(Intent(context, ExecutorService::class.java))
                }
            }
        }
    }
}
