package com.meganet.syrex.ussd

import com.meganet.syrex.data.SimBalanceStore

/**
 * Escolhe o SIM com base no saldo em cache.
 */
object SimSelector {

    data class Choice(
        val sim: String,
        val reason: String
    )

    fun choose(
        store: SimBalanceStore,
        neededMb: Int,
        preferred: String = "1"
    ): Choice {
        val s1 = store.get("1")
        val s2 = store.get("2")

        val pref = if (preferred == "2") "2" else "1"
        val other = if (pref == "1") "2" else "1"

        val prefBal = store.get(pref)
        val otherBal = store.get(other)

        // Se o preferido tem saldo suficiente → usa
        if (prefBal.mb != null && prefBal.mb >= neededMb) {
            return Choice(pref, "SIM$pref tem ${prefBal.mb} MB (≥ $neededMb)")
        }

        // Tenta o outro
        if (otherBal.mb != null && otherBal.mb >= neededMb) {
            return Choice(other, "SIM$pref insuficiente → SIM$other tem ${otherBal.mb} MB")
        }

        // Nenhum tem
        val msg = buildString {
            append("Nenhum SIM com ≥ $neededMb MB. ")
            append("SIM1=${s1.mb ?: "?"} | SIM2=${s2.mb ?: "?"}")
        }
        return Choice("", msg)
    }
}
