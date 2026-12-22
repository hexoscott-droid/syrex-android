package com.meganet.syrex.data

import android.content.Context
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import com.meganet.syrex.settings.SyrexSettings
import com.meganet.syrex.util.CacheSync
import com.meganet.syrex.util.SyrexLog

/**
 * Detecta troca de cartão SIM por slot e reseta automaticamente o contador
 * desse SIM.
 *
 * O cartão é identificado apenas pelo ICCID. Quando o ICCID de um slot muda,
 * só o contador desse slot é zerado; o outro SIM mantém o contador.
 *
 * Se o ICCID não estiver disponível nesse slot, o contador não é resetado
 * (evita resets falsos por reinício ou recarga do mesmo cartão).
 *
 * Reset de todos os contadores continua a ser manual (botão existente).
 */
object SimCardTracker {

    private const val PREFS = "syrex_sim_cards"

    /**
     * Compara os cartões atuais com os guardados. Devolve os SIMs ("1"/"2")
     * cujo contador foi resetado nesta chamada.
     */
    fun verificarTroca(context: Context): List<String> {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val atuais = lerCartoes(app)
        if (atuais.isEmpty()) return emptyList()

        val settings = SyrexSettings(app)
        val resetados = mutableListOf<String>()
        val editor = prefs.edit()

        for ((sim, digital) in atuais) {
            val anterior = prefs.getString("cartao_sim$sim", null)
            if (anterior.isNullOrBlank() || !anterior.startsWith("iccid:")) {
                // Primeira leitura ou estado antigo sem ICCID: só guarda, não reseta.
                editor.putString("cartao_sim$sim", digital)
                continue
            }
            if (anterior != digital) {
                editor.putString("cartao_sim$sim", digital)
                settings.resetContadorSim(sim)
                resetados.add(sim)
            }
        }
        editor.apply()

        if (resetados.isNotEmpty()) {
            settings.limparPausaOperacional()
            settings.servicoPausado = false
            SyrexLog.i(
                "SIM",
                "Cartão trocado no SIM ${resetados.joinToString("/")} — contador resetado automaticamente"
            )
            try {
                CacheSync.registrar(app)
                CacheSync.notificar(app)
            } catch (_: Exception) {
            }
        }
        return resetados
    }

    /**
     * Lê o ICCID de cada slot ocupado: "1" → slot 0, "2" → slot 1.
     * Slots sem ICCID disponível ficam de fora (não geram reset).
     */
    private fun lerCartoes(context: Context): Map<String, String> {
        return try {
            val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE)
                as? SubscriptionManager ?: return emptyMap()
            val lista = sm.activeSubscriptionInfoList ?: return emptyMap()
            val out = mutableMapOf<String, String>()
            for (info in lista) {
                val sim = when (info.simSlotIndex) {
                    0 -> "1"
                    1 -> "2"
                    else -> null
                } ?: continue
                val iccid = try {
                    // getIccId() não é API pública; o serial do SIM dá o ICCID.
                    val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                    @Suppress("DEPRECATION")
                    val serial = tm?.createForSubscriptionId(info.subscriptionId)?.simSerialNumber
                    serial?.trim()
                } catch (_: SecurityException) {
                    null
                } catch (_: Exception) {
                    null
                }
                if (iccid.isNullOrBlank()) {
                    // Sem ICCID não há prova de troca: mantém o estado guardado.
                    SyrexLog.w("SIM", "SIM$sim sem ICCID disponível — reset automático ignorado")
                    continue
                }
                out[sim] = "iccid:$iccid"
            }
            out
        } catch (_: SecurityException) {
            emptyMap()
        } catch (_: Exception) {
            emptyMap()
        }
    }
}
