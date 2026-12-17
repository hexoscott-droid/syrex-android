package com.meganet.syrex.data

import android.content.Context
import com.meganet.syrex.model.SimBalance
import org.json.JSONObject

/**
 * Persistência do saldo (MB + MT) por SIM.
 *
 * Conceitos:
 *  - "mb" → megabytes (transferências diárias)
 *  - "mt" → meticais (compras semanal/mensal) — Float para aceitar centavos
 *  - "manual" → o MB foi metido à mão (SMS/USSD não sobrepõe)
 *  - "origem" → de onde veio o último valor
 *  - "updatedAt" → timestamp da última alteração
 *
 * Retrocompatível: JSON antigo sem "mt" carrega com mt = null.
 */
class SimBalanceStore(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("syrex_balance", Context.MODE_PRIVATE)

    // ============================================================
    // LEITURA
    // ============================================================

    fun get(sim: String): SimBalance {
        val json = prefs.getString("sim_$sim", null) ?: return SimBalance.VAZIO
        return try {
            val o = JSONObject(json)
            SimBalance(
                mb = if (o.has("mb") && !o.isNull("mb")) o.getInt("mb") else null,
                mt = if (o.has("mt") && !o.isNull("mt")) o.getDouble("mt").toFloat() else null,
                manual = o.optBoolean("manual", false),
                updatedAt = o.optLong("updatedAt", 0L),
                origem = try {
                    SimBalance.Origem.valueOf(o.optString("origem", "DESCONHECIDO"))
                } catch (_: Exception) {
                    SimBalance.Origem.DESCONHECIDO
                }
            )
        } catch (_: Exception) {
            SimBalance.VAZIO
        }
    }

    fun snapshot(): Map<String, SimBalance> = mapOf(
        "1" to get("1"),
        "2" to get("2")
    )

    // ============================================================
    // ESCRITA — base
    // ============================================================

    /**
     * Guarda um SimBalance completo (mb + mt + manual + updatedAt + origem).
     */
    fun set(sim: String, balance: SimBalance) {
        val o = JSONObject().apply {
            if (balance.mb != null) put("mb", balance.mb) else put("mb", JSONObject.NULL)
            if (balance.mt != null) put("mt", balance.mt.toDouble()) else put("mt", JSONObject.NULL)
            put("manual", balance.manual)
            put("updatedAt", balance.updatedAt)
            put("origem", balance.origem.name)
        }
        prefs.edit().putString("sim_$sim", o.toString()).apply()
        // Sincronização centralizada: qualquer alteração de cache dispara
        // heartbeat com o estado completo (SIM1 + SIM2) para o bot.
        try { com.meganet.syrex.util.CacheSync.notificar(appContext) } catch (_: Exception) {}
    }

    // ============================================================
    // MB — manual / sms / ussd / desconto / adicionar
    // ============================================================

    /**
     * Atalho: marca como manual (utilizador escreveu MB).
     * Preserva o saldo MT existente do SIM.
     */
    fun setManual(sim: String, mb: Int) {
        val atual = get(sim)
        set(sim, atual.comoManual(mb))
    }

    /**
     * Atalho: veio de SMS (só MB).
     * Se o SIM já estava em modo manual, NÃO substitui automaticamente.
     */
    fun setFromSms(sim: String, mb: Int): SimBalance {
        val atual = get(sim)
        if (atual.manual) return atual
        val novo = atual.comoSms(mb)
        set(sim, novo)
        return novo
    }

    /**
     * Legacy — consulta USSD só de MB (mantido para compatibilidade).
     * @deprecated Usar `setFromUssdCompleto(sim, mb, mt, forcar)`.
     */
    @Deprecated("Use setFromUssdCompleto(sim, mb, mt, forcar)")
    fun setFromUssd(sim: String, mb: Int): SimBalance {
        val atual = get(sim)
        if (atual.manual) return atual
        val novo = atual.comoUssd(mb)
        set(sim, novo)
        return novo
    }

    /**
     * Desconta MB após transferência bem-sucedida.
     * Preserva a flag manual.
     */
    fun descontar(sim: String, mb: Int): SimBalance {
        val atual = get(sim)
        val novo = atual.descontar(mb)
        set(sim, novo)
        return novo
    }

    /**
     * Adiciona MB ao saldo (compra de pacote semanal/mensal).
     * Preserva a flag manual.
     */
    fun adicionar(sim: String, mb: Int): SimBalance {
        val atual = get(sim)
        val novo = atual.adicionar(mb)
        set(sim, novo)
        return novo
    }

    // ============================================================
    // USSD COMPLETO (MB + MT) — consulta *100#
    // ============================================================

    /**
     * Aplica o resultado de uma consulta USSD (MB e/ou MT).
     *
     * @param mb Lido do ecrã (null = não encontrado)
     * @param mt Lido do ecrã (null = não encontrado)
     * @param forcar true = clique manual → sobrepõe valores manuais
     *               false = background → preserva valor manual de MB
     *
     * Nota: MT é sempre actualizado (só o USSD nos dá MT).
     */
    fun setFromUssdCompleto(
        sim: String,
        mb: Int?,
        mt: Float?,
        forcar: Boolean = true
    ): SimBalance {
        val atual = get(sim)
        val novo = atual.comoUssd(mb, mt, forcar)
        set(sim, novo)
        return novo
    }

    // ============================================================
    // MT — manual / desconto / validação
    // ============================================================

    /**
     * Admin insere MT à mão (ex: "tenho 50 MT no SIM1").
     * Não toca no MB.
     */
    fun setManualMt(sim: String, mt: Float): SimBalance {
        val atual = get(sim)
        val novo = atual.comoManualMt(mt)
        set(sim, novo)
        return novo
    }

    /**
     * Após compra OK: desconta o preço em MT.
     */
    fun descontarMt(sim: String, mt: Float): SimBalance {
        val atual = get(sim)
        val novo = atual.descontarMt(mt)
        set(sim, novo)
        return novo
    }

    /**
     * Validação antes de compra.
     */
    fun temMtSuficiente(sim: String, valor: Float): Boolean {
        return get(sim).temMtSuficiente(valor)
    }

    // ============================================================
    // MANUTENÇÃO
    // ============================================================

    /**
     * Limpa o valor manual de MB (volta a aceitar SMS/USSD).
     * Não toca em MT.
     */
    fun limparManual(sim: String) {
        val atual = get(sim)
        val novo = atual.copy(
            manual = false,
            updatedAt = System.currentTimeMillis(),
            origem = SimBalance.Origem.DESCONHECIDO
        )
        set(sim, novo)
    }

    /**
     * Apaga tudo (usado no desemparelhamento).
     */
    fun limparTudo() {
        prefs.edit().clear().apply()
        try { com.meganet.syrex.util.CacheSync.notificar(appContext) } catch (_: Exception) {}
    }

    // ============================================================
    // FLAG needsRefresh (Recebeste → *100# refresh)
    // ============================================================
    fun markNeedsRefresh(sim: String) {
        prefs.edit().putBoolean("sim_${sim}_needs_refresh", true).apply()
    }
    fun needsRefresh(sim: String): Boolean =
        prefs.getBoolean("sim_${sim}_needs_refresh", false)
    fun limparNeedsRefresh(sim: String) {
        prefs.edit().putBoolean("sim_${sim}_needs_refresh", false).apply()
    }

    // ============================================================
    // VERIFICAÇÃO DE DIVERGÊNCIA
    // ============================================================

    /**
     * Quando chega um valor SMS/USSD e o SIM está manual, a UI quer
     * mostrar um aviso "detectei X, queres substituir?".
     *
     * Devolve o valor detectado SE for diferente do manual.
     * Devolve null se não há divergência.
     */
    fun detectarDivergencia(sim: String, valorDetectado: Int): Int? {
        val atual = get(sim)
        if (!atual.manual) return null
        if (atual.mb == null) return valorDetectado
        if (atual.mb == valorDetectado) return null
        return valorDetectado
    }

    // ============================================================
    // v3.2 — FRESCURA DO CACHE
    // ============================================================

    /**
     * Idade do cache em ms. Devolve Long.MAX_VALUE se nunca foi atualizado.
     */
    fun idadeMs(sim: String): Long {
        val updatedAt = get(sim).updatedAt
        if (updatedAt <= 0L) return Long.MAX_VALUE
        val idade = System.currentTimeMillis() - updatedAt
        return if (idade < 0L) 0L else idade
    }

    /**
     * Cache está stale? Default: > 30 minutos.
     *
     * Se nunca foi atualizado, considera stale (Long.MAX_VALUE > limite).
     */
    fun estaStale(sim: String, limiteMs: Long = 30L * 60L * 1000L): Boolean {
        return idadeMs(sim) > limiteMs
    }
}
