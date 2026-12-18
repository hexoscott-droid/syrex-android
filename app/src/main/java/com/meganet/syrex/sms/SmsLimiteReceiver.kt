package com.meganet.syrex.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.telephony.SubscriptionManager
import android.util.Log
import com.meganet.syrex.data.ContadorStore
import com.meganet.syrex.data.FilaLocalStore
import com.meganet.syrex.settings.SyrexSettings
import com.meganet.syrex.util.SyrexLog

/**
 * v3.0 — Captura SMS "Atingiste o limite diário" da operadora.
 *
 * Quando recebido:
 *  1. Sincroniza contador do SIM para o limite exato
 *  2. Se ambos SIMs ficam em limite → pausa operacional + notifica bot (1x)
 *  3. Se apenas um → apenas sincroniza (o outro SIM continua)
 *
 * Não confundir com SmsBalanceReceiver (saldo MB) — receivers diferentes.
 */
class SmsLimiteReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "SyrexLimite"
    }

    override fun onReceive(context: Context, intent: Intent) {
        com.meganet.syrex.util.CacheSync.registrar(context)
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        val body = messages.joinToString("") { it.messageBody ?: "" }
        val sender = messages.firstOrNull()?.originatingAddress ?: ""

        if (!isLimiteSms(body, sender)) return

        Log.i(TAG, "SMS limite detectado de=$sender body=${body.take(120)}")
        SyrexLog.w("LIMITE", "SMS da operadora: ${body.take(100)}")

        val subId = intent.extras
            ?.getInt(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, -1)
            ?.takeIf { it >= 0 }
            ?: intent.extras?.getInt("subscription", -1)
            ?: -1
        val sim = mapearSubscriptionParaSim(context, subId)

        val settings = SyrexSettings(context)
        val contador = ContadorStore(settings)

        val countAntes = contador.count(sim)
        val limite = contador.limite(sim)
        contador.marcarLimite(sim)
        val countDepois = contador.count(sim)

        try {
            com.meganet.syrex.util.AlertaNotifier.notificarLimite(
                context, sim.toIntOrNull(), countDepois, limite
            )
        } catch (_: Exception) {
        }

        SyrexLog.w("LIMITE", "SIM" + sim + ": " + countAntes + "/" + limite + " → " + countDepois + "/" + limite)

        if (contador.ambosEsgotados()) {
            SyrexLog.w("LIMITE", "Ambos SIMs em limite — pausa operacional")
            settings.activarPausaOperacional("limite_operadora_ambos")
        }

        // Sincronizar com o bot: enviar heartbeat com contadores/limites actualizados.
        try {
            val c = contador
            val p = com.meganet.syrex.data.PedidoStore(context)
            val f = com.meganet.syrex.data.FilaLocalStore(context)
            com.meganet.syrex.util.Heartbeat.enviarAgora(context, settings, c, p, f, "saldo")
        } catch (e: Exception) {
            Log.w(TAG, "heartbeat (sms limite): " + e.message)
        }
    }

    /** Detecta SMS de limite diário garantindo que veio da operadora (anti-spoofing). */
    private fun isLimiteSms(body: String, sender: String): Boolean {
        if (!ehRemetenteOperadora(sender)) {
            Log.w(TAG, "[ANTI-SPOOF] SMS de limite ignorado — remetente não oficial: $sender")
            return false
        }
        val b = body.lowercase()
        val temMarcador =
            b.contains("limite diario") ||
            b.contains("limite diário") ||
            (b.contains("limite") && b.contains("transfer")) ||
            (b.contains("atingiste") && b.contains("limite")) ||
            (b.contains("atingiu") && b.contains("limite"))
        if (!temMarcador) return false

        return b.contains("megas") || b.contains("transferencias") ||
               b.contains("transferências") || b.contains("vodacom") ||
               b.contains("tenta novamente amanha") || b.contains("tenta novamente amanhã")
    }

    private fun ehRemetenteOperadora(sender: String): Boolean {
        val limpo = sender.trim()
        if (limpo.isEmpty()) return false
        val s = limpo.lowercase().replace("+", "").replace(" ", "").replace("-", "")
        val soDigitos = s.filter { it.isDigit() }
        // Rejeita números normais de assinante (>= 8 dígitos, ex.: 84xxxxxxx, 25884xxxxxxx)
        if (s == soDigitos && soDigitos.length >= 8) return false

        val alfaOficial =
            s.contains("vodacom") || s.contains("mpesa") || s.contains("m-pesa") ||
            s.contains("mcel") || s.contains("tmcel") || s.contains("movitel")
        val shortcodeOficial = (s == soDigitos && soDigitos.length in 3..6)
        return alfaOficial || shortcodeOficial
    }

    private fun mapearSubscriptionParaSim(context: Context, subId: Int): String {
        if (subId < 0) return "1"
        return try {
            val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE)
                as? SubscriptionManager ?: return "1"
            val info = sm.getActiveSubscriptionInfo(subId)
                ?: sm.activeSubscriptionInfoList?.firstOrNull { it.subscriptionId == subId }
            when (info?.simSlotIndex) {
                0 -> "1"
                1 -> "2"
                else -> "1"
            }
        } catch (_: Exception) {
            "1"
        }
    }
}
