package com.meganet.syrex.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.meganet.syrex.MainActivity
import com.meganet.syrex.R
import com.meganet.syrex.license.LicenseManager
import com.meganet.syrex.settings.SyrexSettings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Alertas Android do Syrex: limite diário atingido e licença a expirar.
 *
 * A falha de pedido e o saldo baixo continuam no [FalhaNotifier], que também
 * respeita a opção "Alertas activos".
 *
 * Cada aviso é emitido no máximo uma vez por dia (por chave) para não inundar
 * o telefone de notificações.
 */
object AlertaNotifier {

    private const val CHANNEL_ID = "syrex_alertas"
    private const val CHANNEL_NOME = "Alertas do Syrex"
    private const val PREFS = "syrex_alertas_estado"

    fun init(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID, CHANNEL_NOME, NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Limites diários, licença e outros avisos do Syrex"
            }
        )
    }

    fun alertasAtivos(context: Context): Boolean = try {
        SyrexSettings(context).alertasAtivos
    } catch (_: Exception) {
        true
    }

    /** Avisa que o SIM indicado atingiu o limite diário. */
    fun notificarLimite(context: Context, sim: Int?, count: Int, limite: Int) {
        if (!alertasAtivos(context)) return
        val chave = "limite_sim_${sim ?: 0}"
        if (jaAvisadoHoje(context, chave)) return
        val s = sim?.takeIf { it == 1 || it == 2 }?.toString() ?: "?"
        notificar(
            context = context,
            id = 2000 + (sim ?: 0),
            titulo = "⚠ SIM $s atingiu o limite diário",
            texto = "Contador $count/$limite. As transferências deste SIM ficam em espera até ao reset diário."
        )
        marcarAvisoHoje(context, chave)
    }

    /** Avisa quando a licença expirou ou expira nos próximos 3 dias. */
    fun verificarLicenca(context: Context) {
        if (!alertasAtivos(context)) return
        try {
            val settings = SyrexSettings(context)
            if (settings.isAdminDevice() || settings.godModeAtivo) return

            val lic = LicenseManager(context, settings).estadoAtual()
            if (lic.licencaAte.isBlank()) return

            val expirada = lic.estaExpirada()
            val dias = lic.diasRestantes()
            if (!expirada && dias > 3) return

            if (jaAvisadoHoje(context, "licenca")) return

            val titulo = when {
                expirada -> "Licença expirada"
                dias <= 0 -> "Licença expira hoje"
                dias == 1 -> "Licença expira amanhã"
                else -> "Licença expira em $dias dias"
            }
            notificar(
                context = context,
                id = 2003,
                titulo = "🔑 $titulo",
                texto = "Renova a licença para continuares a receber pedidos. Validade: ${lic.licencaAte}."
            )
            marcarAvisoHoje(context, "licenca")
        } catch (_: Exception) {
            // silencioso — nunca estragar o funcionamento do app por um alerta
        }
    }

    // ============================================================
    // INTERNO
    // ============================================================

    private fun notificar(context: Context, id: Int, titulo: String, texto: String) {
        try {
            init(context)
            val nm = context.getSystemService(NotificationManager::class.java) ?: return

            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pi = PendingIntent.getActivity(
                context, id, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val n = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(titulo)
                .setContentText(texto)
                .setStyle(NotificationCompat.BigTextStyle().bigText(texto))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()

            nm.notify(id, n)
        } catch (_: Exception) {
            // silencioso
        }
    }

    private fun hoje(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())

    private fun jaAvisadoHoje(context: Context, chave: String): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getString(chave, "") == hoje()
    }

    private fun marcarAvisoHoje(context: Context, chave: String) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString(chave, hoje()).apply()
    }
}
