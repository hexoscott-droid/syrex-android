package com.meganet.syrex.util

/** Apenas pedidos controlados MX1-. Não altera os pedidos SkyByte antigos. */
object TenantSim1Policy {
    const val VERSION = 1
    fun isControlled(ref: String): Boolean = ref.startsWith("MX1-")
    fun refusal(
        ref: String, sim: String, type: String, mb: Int, cachedMb: Int?,
        count: Int, limit: Int, attempt: Int, redelivery: Boolean
    ): String? {
        if (!Regex("MX1-[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}").matches(ref)) return "ref_controlada_invalida"
        if (sim != "1" || type != "DIARIO") return "apenas_sim1_diario"
        if (attempt != 1 || redelivery) return "repeticao_controlada_bloqueada"
        if (mb !in 1..10240) return "volume_controlado_invalido"
        if (cachedMb == null || cachedMb < mb) return "cache_sim1_insuficiente"
        if (count < 0 || limit <= 0 || count >= limit) return "limite_sim1"
        return null
    }
}
