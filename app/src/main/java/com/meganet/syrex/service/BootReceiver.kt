package com.meganet.syrex.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.meganet.syrex.settings.SyrexSettings

/**
 * Arranca o ExecutorService após reinício do telemóvel
 * se o motor estava ligado antes de desligar.
 */
class BootReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "SyrexBoot"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != "android.intent.action.QUICKBOOT_POWERON" &&
            action != "com.htc.intent.action.QUICKBOOT_POWERON") {
            return
        }

        val settings = SyrexSettings(context)
        if (!settings.motorOn) {
            Log.i(TAG, "Motor estava OFF — não arranca")
            return
        }

        Log.i(TAG, "Motor estava ON — arranca serviço")

        val serviceIntent = Intent(context, ExecutorService::class.java).apply {
            this.action = ExecutorService.ACTION_START
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ContextCompat.startForegroundService(context, serviceIntent)
            } else {
                context.startService(serviceIntent)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Falha ao arrancar serviço no boot (restrição Android 12+?): ${e.message}", e)
        }
    }
}
