package com.meganet.syrex.remote

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log

/**
 * Guarda o consentimento de captura de ecrã em memória e controla a partilha
 * automática. O token MediaProjection não pode ser escrito em disco (contém um
 * Binder), por isso o consentimento só sobrevive enquanto o processo viver.
 */
object RemoteSupportConsent {
    private const val TAG = "RemoteSupportConsent"
    private const val PREFS = "syrex_remote_prefs"
    private const val KEY_AUTO = "auto_share"
    private const val KEY_BATTERY_ASKED = "battery_asked"

    @Volatile private var code: Int = Int.MIN_VALUE
    @Volatile private var data: Intent? = null

    fun set(resultCode: Int, resultData: Intent?) {
        code = resultCode
        data = resultData
        Log.i(TAG, "consentimento guardado code=$resultCode data=${resultData != null}")
    }

    fun temConsentimento(): Boolean = data != null && code != Int.MIN_VALUE

    fun resultCode(): Int = code
    fun resultData(): Intent? = data

    fun clear() {
        code = Int.MIN_VALUE
        data = null
    }

    fun isAutoShare(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO, false)

    fun setAutoShare(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_AUTO, enabled).apply()
        if (!enabled) clear()
    }

    /** Chamado em onResume: retoma a partilha sem voltar a pedir permissão. */
    fun autoStartIfEnabled(ctx: Context) {
        if (!isAutoShare(ctx)) return
        if (RemoteSupportHolder.active) return
        if (!temConsentimento()) {
            Log.i(TAG, "auto_share activo mas sem consentimento em memoria (necessario um toque em Partilhar)")
        } else {
            Log.i(TAG, "a retomar partilha automaticamente")
            com.meganet.syrex.service.RemoteSupportService.start(ctx, code, data!!)
            return
        }
        pedirIsencaoBateria(ctx)
    }

    /** Exclui o Syrex da optimização de bateria (uma única vez). */
    fun pedirIsencaoBateria(ctx: Context) {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_BATTERY_ASKED, false)) return
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        if (pm.isIgnoringBatteryOptimizations(ctx.packageName)) {
            prefs.edit().putBoolean(KEY_BATTERY_ASKED, true).apply()
            return
        }
        val act = ctx as? Activity ?: return
        prefs.edit().putBoolean(KEY_BATTERY_ASKED, true).apply()
        try {
            val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            i.data = android.net.Uri.parse("package:" + ctx.packageName)
            act.startActivity(i)
            Log.i(TAG, "pedido de isencao de bateria apresentado")
        } catch (e: Exception) {
            Log.w(TAG, "pedirIsencaoBateria: ${e.message}")
        }
    }
}
