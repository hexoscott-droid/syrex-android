package com.meganet.syrex.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.telephony.SubscriptionManager
import android.util.Log
import com.meganet.syrex.data.SimBalanceStore
import com.meganet.syrex.service.ExecutorService

/**
 * Captura SMS Vodacom e actualiza o saldo MB do SIM correcto.
 *
 * SMS aceites (padrão obrigatório "Saldo:" ou "Mensal:"):
 *   "Saldo: 0.07MT, Mensal: 450MB/04-Oct."
 *   "Saldo: 0MT, Mensal: 4768MB"
 *
 * SMS rejeitados (confirmação de operação — NÃO são saldo):
 *   "Transferiste com sucesso 100MB validos por 24h..."
 *   "Recebeste 100MT de 258..."
 *   "Enviado 500MB para..."
 *
 * ⚠️ FIX v2 (Bug 1):
 *   - Rejeita explicitamente SMS de transferência/recebimento
 *   - Parser só aceita "Saldo:" ou "Mensal:" (sem fallback "qualquer XXX MB")
 *   - Mapeia `subscriptionId` do SMS → SIM 1 ou SIM 2 (dual-SIM)
 *
 * Só actualiza MB. Não toca em MT.
 * Se o SIM estiver em modo manual, `setFromSms` não sobrepõe.
 */
class SmsBalanceReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "SyrexSMS"
    }

    override fun onReceive(context: Context, intent: Intent) {
        com.meganet.syrex.util.CacheSync.registrar(context)
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        val body = messages.joinToString("") { it.messageBody ?: "" }
        val sender = messages.firstOrNull()?.originatingAddress ?: ""

        Log.d(TAG, "De $sender: $body")

        // ── Filtro 1: rejeitar SMS de operação ──
        if (!isBalanceSms(body, sender)) {
            Log.d(TAG, "[IGNORADO] não é SMS de saldo")
            return
        }

        // ── Parser rigoroso: exige "Saldo:" ou "Mensal:" ──
        val parsed = parseBalance(body)
        if (parsed.mb == null) {
            Log.d(TAG, "[IGNORADO] texto de saldo sem MB reconhecível")
            return
        }

        // ── Mapeamento SIM pelo subscriptionId (API padrão + fallback OEM) ──
        val subId = intent.extras
            ?.getInt(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, -1)
            ?.takeIf { it >= 0 }
            ?: intent.extras?.getInt("subscription", -1)
            ?: -1
        val sim = mapearSubscriptionParaSim(context, subId)

        val store = SimBalanceStore(context)
        val resultado = store.setFromSms(sim, parsed.mb)
        // 3.8 · A5 — entrou saldo por SMS: pedir já a retoma dos pedidos em
        // espera de crédito (antes só o watchdog de 15 s os via).
        try {
            ExecutorService.pedirVerificacaoCreditoSeACorrer("sms_saldo_sim" + sim)
        } catch (e: Exception) {
            Log.w(TAG, "gatilho crédito (sms): " + e.message)
        }

        // Sincronizar com o bot: enviar heartbeat com saldos/contadores/limites
        // actualizados para que o bot liberte bloqueios de devolução quando o
        // recurso se repôs.
        try {
            val s = com.meganet.syrex.settings.SyrexSettings(context)
            val c = com.meganet.syrex.data.ContadorStore(s)
            val p = com.meganet.syrex.data.PedidoStore(context)
            val f = com.meganet.syrex.data.FilaLocalStore(context)
            com.meganet.syrex.util.Heartbeat.enviarAgora(context, s, c, p, f, "saldo")
        } catch (e: Exception) {
            Log.w(TAG, "heartbeat (sms saldo): " + e.message)
        }

        Log.i(
            TAG,
            "SIM$sim (subId=$subId) após SMS: mb=${parsed.mb} → $resultado"
        )
    }

    // ============================================================
    // FILTRO — rejeita SMS de operação
    // ============================================================

    private fun isBalanceSms(body: String, sender: String): Boolean {
        val b = body.lowercase()

        // 1) Rejeitar explicitamente SMS de operação (a fonte do bug)
        val ehOperacao =
            b.contains("transferiste") ||
            b.contains("transferência") ||
            b.contains("transferencia") ||
            b.contains("recebeste") ||
            b.contains("recebeu") ||
            b.contains("enviado") ||
            b.contains("enviada") ||
            b.contains("carregaste") ||
            b.contains("compra efectuada") ||
            b.contains("compra efetuada")

        if (ehOperacao) return false

        // 2) Aceitar APENAS se tiver marcador de saldo
        val temMarcadorSaldo =
            b.contains("saldo:") ||
            b.contains("saldo ") ||
            b.contains("mensal:") ||
            b.contains("mensal ") ||
            b.contains("dados:") ||
            b.contains("internet:")

        if (!temMarcadorSaldo) return false

        // 3) Anti-spoofing rigoroso: bloqueia números de assinante (84xxxxxxx / 25884xxxxxxx)
        //    e aceita apenas IDs oficiais da operadora ou shortcodes curtos (3..6 dígitos)
        val deOperadora = ehRemetenteOperadora(sender)
        if (!deOperadora) {
            Log.w(TAG, "[ANTI-SPOOF] SMS saldo rejeitado de remetente não oficial: $sender")
            return false
        }

        // R14: exige operadora conhecida E marcador de saldo
        return temMarcadorSaldo
    }

    private fun ehRemetenteOperadora(sender: String): Boolean {
        val limpo = sender.trim()
        if (limpo.isEmpty()) return false
        val s = limpo.lowercase().replace("+", "").replace(" ", "").replace("-", "")
        val soDigitos = s.filter { it.isDigit() }
        // Rejeita explicitamente números normais de assinante (>= 8 dígitos, ex.: 84xxxxxxx, 25884xxxxxxx)
        if (s == soDigitos && soDigitos.length >= 8) return false

        val alfaOficial =
            s.contains("vodacom") || s.contains("mpesa") || s.contains("m-pesa") ||
            s.contains("mcel") || s.contains("tmcel") || s.contains("movitel")
        val shortcodeOficial = (s == soDigitos && soDigitos.length in 3..6)
        return alfaOficial || shortcodeOficial
    }

    // ============================================================
    // PARSER — exige "Saldo:" ou "Mensal:" (sem fallback solto)
    // ============================================================

    data class Parsed(val mb: Int?)

    private fun parseBalance(body: String): Parsed {
        return Parsed(com.meganet.syrex.ussd.UssdScreen.extrairSaldoMb(body))
    }

    // ============================================================
    // MAPEAMENTO SIM — subscriptionId → "1" | "2"
    // ============================================================

    /**
     * Lê `activeSubscriptionInfoList` do sistema e mapeia o `subId`
     * do SMS recebido para SIM 1 (índice 0) ou SIM 2 (índice 1).
     *
     * Fallbacks (nunca crasha, nunca fica sem SIM):
     *   - subId < 0 (SMS antigo / broadcast sem extras) → SIM 1
     *   - Apenas 1 subscrição activa → SIM 1
     *   - PermissionException → SIM 1
     *   - Qualquer excepção → SIM 1
     */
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
                else -> {
                    Log.w(TAG, "subId=$subId sem simSlotIndex válido (${info?.simSlotIndex}) — fallback SIM 1")
                    "1"
                }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "Sem READ_PHONE_STATE para mapear SIM — fallback SIM 1: ${e.message}")
            "1"
        } catch (e: Exception) {
            Log.w(TAG, "Erro ao mapear subId=$subId — fallback SIM 1: ${e.message}")
            "1"
        }
    }
}
