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

/**
 * v3.3 — Notificação Android quando um pedido falha definitivamente.
 *
 * Cobre o caso onde TTS está desligado ou o utilizador não está a olhar
 * para o ecrã. Cada falha definitiva gera uma notificação visível.
 */
object FalhaNotifier {

    private const val CHANNEL_ID = "syrex_falhas"
    private const val CHANNEL_NOME = "Falhas de pedidos"

    fun init(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID, CHANNEL_NOME, NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Pedidos que falharam definitivamente"
            }
        )
    }

    fun notificar(context: Context, ref: String, motivo: String, detalhe: String = "") {
        if (!AlertaNotifier.alertasAtivos(context)) return
        try {
            init(context)
            val nm = context.getSystemService(NotificationManager::class.java) ?: return

            val ehSaldo = ref.startsWith("SALDO_") || motivo.contains("saldo_baixo", ignoreCase = true)
            val ehIndet = motivo.contains("indeterminado", ignoreCase = true) ||
                motivo.contains("ecra_nao_avancou", ignoreCase = true) ||
                motivo.contains("timeout", ignoreCase = true)

            val destino = if (ehSaldo) MainActivity::class.java
            else com.meganet.syrex.ui.ErrorsActivity::class.java

            val intent = Intent(context, destino).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pi = PendingIntent.getActivity(
                context, if (ehSaldo) 10 else 11, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val motivoTrad = ErrorTranslator.traduzirMotivoTexto(motivo).ifBlank { motivo }
            val titulo = when {
                ehSaldo -> "⚠ Saldo baixo no cartão"
                ehIndet -> "❔ Pedido indeterminado — verificar"
                else -> "✕ Pedido falhou"
            }
            val resumoCurto = if (ehSaldo && detalhe.isNotBlank()) detalhe
            else "$ref · $motivoTrad"

            val textoLongo = buildString {
                if (!ehSaldo) appendLine("Ref: $ref")
                appendLine("Causa: $motivoTrad")
                if (detalhe.isNotBlank()) appendLine(detalhe)
                if (!ehSaldo) append("Toca para ver e resolver em Erros Recentes.")
            }.trim()

            val n = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(titulo)
                .setContentText(resumoCurto)
                .setStyle(NotificationCompat.BigTextStyle().bigText(textoLongo))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()

            val id = (System.currentTimeMillis() % Int.MAX_VALUE).toInt()
            nm.notify(id, n)
        } catch (_: Exception) {
            // silencioso — não queremos crashar o motor por causa de notificação
        }
    }
}
