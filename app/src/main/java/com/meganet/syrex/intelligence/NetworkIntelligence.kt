package com.meganet.syrex.intelligence

import android.content.Context
import android.os.Build
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager

/**
 * Fase 2 — Inteligência de rede SIM (só app, leitura).
 *
 * Mostra operadora, tipo de rede (2G/3G/4G/5G) e roaming.
 * Alguns campos só existem para o SIM de dados por omissão; tudo é lido
 * com proteção para nunca lançar exceção no painel.
 */
object NetworkIntelligence {

    data class SimInfo(
        val slot: Int,
        val operadora: String,
        val tipoRede: String,
        val roaming: Boolean
    )

    data class Info(
        val operadora: String,
        val simOperadora: String,
        val tipoRede: String,
        val roaming: Boolean,
        val sims: List<SimInfo>
    )

    fun ler(context: Context): Info {
        var operadora = "—"
        var simOperadora = "—"
        var tipoRede = "—"
        var roaming = false
        val sims = mutableListOf<SimInfo>()
        try {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            if (tm != null) {
                operadora = tm.networkOperatorName?.takeIf { it.isNotBlank() } ?: "—"
                simOperadora = tm.simOperatorName?.takeIf { it.isNotBlank() } ?: "—"
                tipoRede = tipoRedeDe(tm.dataNetworkType)
                roaming = try { tm.isNetworkRoaming } catch (_: Exception) { false }
            }
            val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
            val lista = try { sm?.activeSubscriptionInfoList } catch (_: Exception) { null }
            if (lista != null) {
                for (sub in lista) {
                    val slot = try { sub.simSlotIndex } catch (_: Exception) { -1 }
                    val nome = try { sub.carrierName?.toString() } catch (_: Exception) { null }
                    var tipo = "—"
                    try {
                        val subTm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                            tm?.createForSubscriptionId(sub.subscriptionId)
                        } else null
                        if (subTm != null) tipo = tipoRedeDe(subTm.dataNetworkType)
                    } catch (_: Exception) {
                    }
                    sims += SimInfo(
                        slot = if (slot >= 0) slot + 1 else 0,
                        operadora = nome?.takeIf { it.isNotBlank() } ?: "—",
                        tipoRede = tipo,
                        roaming = try { sub.isRoaming } catch (_: Exception) { false }
                    )
                }
            }
        } catch (_: Exception) {
        }
        return Info(operadora, simOperadora, tipoRede, roaming, sims)
    }

    private fun tipoRedeDe(tipo: Int): String = when (tipo) {
        TelephonyManager.NETWORK_TYPE_GPRS,
        TelephonyManager.NETWORK_TYPE_EDGE,
        TelephonyManager.NETWORK_TYPE_GSM,
        TelephonyManager.NETWORK_TYPE_CDMA,
        TelephonyManager.NETWORK_TYPE_1xRTT,
        TelephonyManager.NETWORK_TYPE_IDEN -> "2G"
        TelephonyManager.NETWORK_TYPE_UMTS,
        TelephonyManager.NETWORK_TYPE_HSDPA,
        TelephonyManager.NETWORK_TYPE_HSUPA,
        TelephonyManager.NETWORK_TYPE_HSPA,
        TelephonyManager.NETWORK_TYPE_HSPAP,
        TelephonyManager.NETWORK_TYPE_EVDO_0,
        TelephonyManager.NETWORK_TYPE_EVDO_A,
        TelephonyManager.NETWORK_TYPE_EVDO_B,
        TelephonyManager.NETWORK_TYPE_EHRPD -> "3G"
        TelephonyManager.NETWORK_TYPE_LTE,
        TelephonyManager.NETWORK_TYPE_IWLAN -> "4G"
        20 -> "5G" // NETWORK_TYPE_NR
        else -> "—"
    }

    fun resumo(context: Context): String {
        val i = ler(context)
        val sb = StringBuilder()
        sb.append("Operadora: ").append(i.operadora).append('\n')
        sb.append("SIM: ").append(i.simOperadora).append('\n')
        sb.append("Rede de dados: ").append(i.tipoRede)
        if (i.roaming) sb.append(" · roaming")
        sb.append('\n')
        if (i.sims.isNotEmpty()) {
            for (s in i.sims) {
                val slot = if (s.slot > 0) "SIM ${s.slot}" else "SIM"
                sb.append(slot).append(": ").append(s.operadora)
                if (s.tipoRede != "—") sb.append(" · ").append(s.tipoRede)
                if (s.roaming) sb.append(" · roaming")
                sb.append('\n')
            }
        } else {
            sb.append("Cartões ativos: não disponível neste aparelho.\n")
        }
        return sb.toString().trimEnd()
    }
}
